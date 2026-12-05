// Manifest fields and the staged installation flow follow Music Fetch 3300314,
// Copyright (c) 2026 x1f4r, MIT. Android uses WavTape's HTTP stack and storage.
package com.example.echo

import android.util.AtomicFile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit

internal const val ECHO_MAX_LIBRARY_BYTES = 256L * 1024 * 1024
internal const val ECHO_MAX_MANIFEST_BYTES = 64 * 1024L
internal val echoDigest = Regex("[0-9a-f]{64}")
private val versionPattern = Regex("[vV]?([0-9]{1,8})(?:\\.[0-9]{1,8}){0,3}")
private val safePathPart = Regex("[A-Za-z0-9_][A-Za-z0-9_.-]{0,99}")
private val rangePattern = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)")

internal data class EchoPublisherManifest(val version: String, val url: HttpUrl, val sha256: String, val bytes: Long) {
    val publisher: List<String> get() = url.pathSegments.take(2)

    // Music Fetch maintains each format in one release channel and replaces its manifest as the data changes.
    fun updateUrl(): HttpUrl {
        val variant = url.pathSegments.last().removeSuffix(".mfi").removePrefix("melody-index")
        val manifestName = when (variant) {
            "-android", "-mac" -> "manifest$variant.json"
            else -> "manifest.json"
        }
        return url.newBuilder().setPathSegment(url.pathSegments.lastIndex, manifestName).build()
    }

    fun json(): JSONObject = JSONObject().put("version", version).put("url", url.toString())
        .put("sha256", sha256).put("bytes", bytes).put("format", 2)

    companion object {
        fun parse(text: String): EchoPublisherManifest {
            val json = JSONObject(text)
            val url = json.getString("url").toHttpUrlOrNull()?.takeIf(::echoReleaseAssetUrl)
                ?.takeIf { it.pathSegments.last().endsWith(".mfi") }
                ?: throw IOException("Invalid publisher download URL")
            val version = json.getString("version").takeIf(versionPattern::matches)
                ?: throw IOException("Invalid melody library version")
            val minimum = json.optString("min_core")
            if (json.optInt("format") != 2 ||
                (minimum.isNotBlank() && (!versionPattern.matches(minimum) || compareEchoVersions(minimum, "1.1.0") > 0)))
                throw IOException("Unsupported melody library format")
            val digest = json.getString("sha256").lowercase(Locale.ROOT).takeIf(echoDigest::matches)
                ?: throw IOException("Invalid melody library checksum")
            val length = json.getLong("bytes").takeIf { it in 256..ECHO_MAX_LIBRARY_BYTES }
                ?: throw IOException("Invalid melody library length")
            return EchoPublisherManifest(version, url, digest, length)
        }
    }
}

private fun echoReleaseAssetUrl(url: HttpUrl): Boolean =
    url.isHttps && url.port == 443 && url.host == "github.com" && url.username.isEmpty() && url.password.isEmpty() &&
        url.query == null && url.fragment == null && url.pathSegments.size == 6 &&
        url.pathSegments[2] == "releases" && url.pathSegments[3] == "download" &&
        url.pathSegments.all(safePathPart::matches)

internal fun compareEchoVersions(left: String, right: String): Int {
    fun parts(value: String) = value.trimStart('v', 'V').split('.').map { it.toInt() }
    val a = parts(left)
    val b = parts(right)
    for (i in 0 until maxOf(a.size, b.size)) {
        val delta = (a.getOrNull(i) ?: 0).compareTo(b.getOrNull(i) ?: 0)
        if (delta != 0) return delta
    }
    return 0
}

internal class EchoDownloadDeferred(val seconds: Long) : IOException("Publisher asked Echo to retry later")

internal class EchoMelodyDownload(private val client: Call.Factory = http) {
    suspend fun update(current: EchoPublisherManifest): EchoPublisherManifest? =
        get(current.updateUrl()) { response, _ ->
            if (response.code == 404) return@get null
            requireSuccess(response)
            val body = response.body.source()
            if (body.request(ECHO_MAX_MANIFEST_BYTES + 1)) throw IOException("Publisher manifest is too large")
            val next = EchoPublisherManifest.parse(body.readUtf8())
            if (next.publisher != current.publisher || next.updateUrl() != current.updateUrl())
                throw IOException("Publisher release channel changed")
            next.takeIf { compareEchoVersions(it.version, current.version) > 0 }
        }

    suspend fun transfer(manifest: EchoPublisherManifest, file: File, tag: AtomicFile, onProgress: (Int) -> Unit) {
        if (file.length() != manifest.bytes) download(manifest, file, tag, onProgress)
        if (file.length() != manifest.bytes || file.echoSha256() != manifest.sha256) {
            file.delete()
            tag.delete()
            throw IOException("Melody library checksum did not match the publisher")
        }
    }

    private suspend fun download(manifest: EchoPublisherManifest, file: File, tag: AtomicFile, onProgress: (Int) -> Unit) {
        val length = file.length()
        val previousTag = runCatching {
            tag.openRead().use { input -> input.readNBytesCompat(260) }.toString(Charsets.UTF_8)
        }.getOrNull().let(::strongTag)
        val offset = length.takeIf { it in 1 until manifest.bytes && previousTag != null } ?: 0L
        get(manifest.url, offset, previousTag) { response, isCancelled ->
            if (response.code == 416 && offset > 0L) {
                file.delete()
                tag.delete()
                throw IOException("Publisher no longer supports this resume point")
            }
            requireSuccess(response)
            val end = if (response.code == 206) {
                val last = echoRangeEnd(response.header("Content-Range"), offset, manifest.bytes)
                if (offset == 0L || last == null || strongTag(response.header("ETag")) != previousTag) {
                    file.delete()
                    tag.delete()
                    throw IOException("Publisher returned an invalid resume range")
                }
                last
            } else if (response.code == 200 && response.header("Content-Range") == null) manifest.bytes - 1
            else throw IOException("Invalid melody response")
            val start = if (response.code == 206) offset else 0L
            val expected = end - start + 1L
            val contentLength = response.body.contentLength()
            if (contentLength >= 0 && contentLength != expected) throw IOException("Invalid publisher response size")
            if (isCancelled()) throw IOException("Melody download cancelled")
            java.io.FileOutputStream(file, start != 0L).use { output ->
                val validator = strongTag(response.header("ETag"))
                if (validator == null) tag.delete() else tag.writeEchoText(validator)
                response.body.byteStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    var written = start
                    var percent = -1
                    while (true) {
                        if (isCancelled()) throw IOException("Melody download cancelled")
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (written + count > end + 1) throw IOException("Invalid publisher response size")
                        output.write(buffer, 0, count)
                        written += count
                        val progress = (written * 100 / manifest.bytes).toInt()
                        if (progress != percent) {
                            percent = progress
                            onProgress(progress)
                        }
                    }
                    output.fd.sync()
                    if (written != manifest.bytes) throw IOException("Melody download is incomplete")
                }
            }
            Unit
        }
    }

    private suspend fun <T> get(initial: HttpUrl, offset: Long = 0, tag: String? = null,
        consume: (Response, () -> Boolean) -> T): T {
        var url = initial
        repeat(5) {
            val request = Request.Builder().url(url).header("Accept-Encoding", "identity").apply {
                if (offset > 0) {
                    header("Range", "bytes=$offset-")
                    header("If-Range", checkNotNull(tag))
                }
            }.build()
            when (val result = request(request, consume)) {
                is ResponseStep.Value -> return result.value
                is ResponseStep.Redirect -> {
                    val next = url.resolve(result.location)
                    if (next == null || !next.isHttps || next.port != 443 || next.username.isNotEmpty() ||
                        next.password.isNotEmpty() || (next.host !in assetHosts && next != initial))
                        throw IOException("Untrusted publisher redirect")
                    url = next
                }
            }
        }
        throw IOException("Too many publisher redirects")
    }

    private suspend fun <T> request(request: Request,
        consume: (Response, () -> Boolean) -> T): ResponseStep<T> {
        val call = client.newCall(request)
        val answer = CompletableDeferred<Result<ResponseStep<T>>>()
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { answer.complete(Result.failure(e)) }

            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    response.use {
                        if (it.isRedirect) ResponseStep.Redirect(it.header("Location") ?: throw IOException("Missing redirect"))
                        else ResponseStep.Value(consume(it, call::isCanceled))
                    }
                }
                answer.complete(result)
            }
        })
        try {
            return answer.await().getOrThrow()
        } finally {
            if (!answer.isCompleted) {
                call.cancel()
                // The callback owns the open partial file. Leave it closed before a worker can resume.
                withContext(NonCancellable) { answer.join() }
            }
        }
    }

    private sealed interface ResponseStep<out T> {
        data class Value<T>(val value: T) : ResponseStep<T>
        data class Redirect(val location: String) : ResponseStep<Nothing>
    }

    private fun requireSuccess(response: Response) {
        if (response.code == 429 || (response.code == 503 && response.header("Retry-After") != null)) {
            val raw = response.header("Retry-After")
            val seconds = raw?.toLongOrNull() ?: runCatching {
                val until = java.time.ZonedDateTime.parse(raw, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()
                java.time.Duration.between(java.time.Instant.now(), until).seconds
            }.getOrNull() ?: 60L
            throw EchoDownloadDeferred(seconds.coerceIn(1, (Long.MAX_VALUE - System.currentTimeMillis()) / 1_000))
        }
        if (!response.isSuccessful) throw IOException("Publisher returned HTTP ${response.code}")
    }

    private companion object {
        val assetHosts = setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com")
        val http = OkHttpClient.Builder().followRedirects(false).retryOnConnectionFailure(false)
            .connectTimeout(8, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(4, TimeUnit.MINUTES).build()
    }
}

internal fun echoRangeEnd(header: String?, expectedStart: Long, size: Long): Long? {
    val groups = header?.let(rangePattern::matchEntire)?.groupValues ?: return null
    val first = groups[1].toLongOrNull() ?: return null
    val end = groups[2].toLongOrNull() ?: return null
    val total = groups[3].toLongOrNull()
    return end.takeIf { first == expectedStart && total == size && end in first until size }
}

private fun strongTag(value: String?): String? =
    value?.takeIf { it.length in 2..256 && it.first() == '"' && it.last() == '"' &&
        it.substring(1, it.lastIndex).all { char -> char >= '!' && char != '"' && char != '\u007f' } }

internal fun AtomicFile.writeEchoText(value: String) {
    val output = startWrite()
    try {
        output.write(value.toByteArray(Charsets.UTF_8))
        finishWrite(output)
    } catch (error: IOException) {
        failWrite(output)
        throw error
    }
}

internal fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
    val bytes = ByteArray(limit)
    var written = 0
    while (written < limit) {
        val count = read(bytes, written, limit - written)
        if (count <= 0) break
        written += count
    }
    return bytes.copyOf(written)
}

internal suspend fun File.echoSha256(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    return digest.digest().echoHex()
}

internal fun ByteArray.echoHex(): String = joinToString("") { "%02x".format(it) }
