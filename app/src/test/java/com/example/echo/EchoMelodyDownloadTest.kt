package com.example.echo

import android.app.Application
import android.util.AtomicFile
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EchoMelodyDownloadTest {
    @get:Rule val folder = TemporaryFolder()
    private val approved = "https://github.com/publisher/catalogue/releases/download/melody-index-2/melody-index.mfi"
    private val mfi = ByteArray(512) { (it * 19).toByte() }

    @Test fun acceptsMusicFetchManifestAndLimitsItToItsGitHubReleaseChannel() {
        val model = EchoPublisherManifest.parse(manifest())
        assertEquals("2026.11.1", model.version)
        assertEquals(512L, model.bytes)
        assertEquals("https://github.com/publisher/catalogue/releases/download/melody-index-2/manifest.json", model.updateUrl().toString())
        assertTrue(compareEchoVersions("2026.11.10", "2026.11.2") > 0)
        assertEquals(0, compareEchoVersions("v2", "2.0.0"))
        val rejected = listOf(
            manifest(url = approved.replace("https:", "http:")),
            manifest(url = approved.replace("github.com", "github.com.example.com")),
            manifest(url = "$approved?token=untrusted"),
            manifest().replace("\"format\":2", "\"format\":3"),
            manifest().replace("\"1.1.0\"", "\"1.2.0\"")
        )
        assertTrue(rejected.all { runCatching { EchoPublisherManifest.parse(it) }.isFailure })
    }

    @Test fun interruptedDownloadResumesOnlyWithMatchingEntityAndVerifiedByteRange() = runBlocking {
        val requests = CopyOnWriteArrayList<Request>()
        val onProgress = CopyOnWriteArrayList<Int>()
        val downloader = downloader { request ->
            requests += request
            if (request.header("Range") == null) {
                response(request, 200, mfi.copyOf(191), declaredBytes = 512, etag = "\"rev\"")
            } else response(request, 206, mfi.copyOfRange(191, 512), etag = "\"rev\"", range = "bytes 191-511/512")
        }
        val candidate = EchoPublisherManifest.parse(manifest())
        val staged = File(folder.root, "index.part")
        val tag = AtomicFile(File(folder.root, "index.etag"))
        assertTrue(runCatching { downloader.transfer(candidate, staged, tag) { onProgress.add(it) } }.exceptionOrNull() is IOException)
        assertEquals(191L, staged.length())
        downloader.transfer(candidate, staged, tag) { onProgress.add(it) }
        assertArrayEquals(mfi, staged.readBytes())
        assertEquals(listOf(null, "bytes=191-"), requests.map { it.header("Range") })
        assertEquals("\"rev\"", requests.last().header("If-Range"))
        assertEquals(100, onProgress.last())
    }

    @Test fun rejectedRangeNeverAppendsAndAServerReturning200RestartsCleanly() = runBlocking {
        val requests = CopyOnWriteArrayList<Request>()
        val candidate = EchoPublisherManifest.parse(manifest())
        val staged = File(folder.root, "index.part").apply { writeBytes(mfi.copyOf(191)) }
        val tag = AtomicFile(File(folder.root, "index.etag")).apply { writeEchoText("\"old\"") }
        val invalid = downloader { request ->
            requests += request
            response(request, 206, mfi.copyOfRange(191, 512), etag = "\"new\"", range = "bytes 191-511/512")
        }
        assertTrue(runCatching { invalid.transfer(candidate, staged, tag) {} }.exceptionOrNull() is IOException)
        assertFalse(staged.exists())
        assertFalse(tag.baseFile.exists())
        staged.writeBytes(ByteArray(191))
        tag.writeEchoText("\"old\"")
        downloader { request ->
            requests += request
            response(request, 200, mfi, etag = "\"new\"")
        }.transfer(candidate, staged, tag) {}
        assertArrayEquals(mfi, staged.readBytes())
        assertEquals(listOf("bytes=191-", "bytes=191-"), requests.map { it.header("Range") })
        assertNull(echoRangeEnd("bytes 191-515/512", 191, 512))
        assertNull(echoRangeEnd("bytes 190-511/512", 191, 512))
        assertEquals(371L, echoRangeEnd("bytes 191-371/512", 191, 512))
    }

    @Test fun refreshRequiresTheSameApprovedChannelAndHonorsPublisherCooldown() = runBlocking {
        val current = EchoPublisherManifest.parse(manifest())
        val update = downloader { request -> response(request, 200, manifest(version = "2026.12.2").toByteArray()) }
        assertEquals("2026.12.2", update.update(current)?.version)
        val rollback = downloader { request -> response(request, 200, manifest(version = "2026.9.1").toByteArray()) }
        assertNull(rollback.update(current))
        val switched = downloader { request ->
            response(request, 200, manifest(version = "2026.12.2", url = approved.replace("/publisher/", "/different/")).toByteArray())
        }
        assertTrue(runCatching { switched.update(current) }.exceptionOrNull() is IOException)
        val limited = downloader { request ->
            response(request, 429, ByteArray(0)).newBuilder().header("Retry-After", "7200").build()
        }
        assertEquals(7_200L, (runCatching { limited.update(current) }.exceptionOrNull() as EchoDownloadDeferred).seconds)
    }

    @Test fun completeDownloadsWithDifferentContentsAreDiscarded() = runBlocking {
        val candidate = EchoPublisherManifest.parse(manifest())
        val staged = File(folder.root, "index.part")
        val tag = AtomicFile(File(folder.root, "index.etag"))
        val wrongFile = mfi.reversedArray()
        val downloader = downloader { request -> response(request, 200, wrongFile, etag = "\"valid\"") }
        val failed = runCatching { downloader.transfer(candidate, staged, tag) {} }.exceptionOrNull()
        assertTrue(failed is IOException)
        assertFalse(staged.exists())
        assertFalse(tag.baseFile.exists())
    }

    @Test fun corruptInstalledLibraryIsNoLongerReportedReady() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val root = File(app.noBackupFilesDir, "echo-melodies").apply { mkdirs() }
        val candidate = EchoPublisherManifest.parse(manifest())
        val installed = File(root, "${candidate.sha256}.mfi").apply { writeBytes(mfi) }
        AtomicFile(File(root, "active.json")).writeEchoText(candidate.json().toString())
        val library = EchoMelodyLibrary(app)
        assertEquals(candidate.version, library.installedVersion())
        val oldStamp = installed.lastModified()
        installed.writeBytes(mfi.reversedArray())
        assertTrue(installed.setLastModified(oldStamp + 2_000))
        assertNull(library.installedVersion())
        root.deleteRecursively()
        Unit
    }

    @Test fun rejectsRedirectsOutsideGitHubReleaseAssets() = runBlocking {
        val requests = CopyOnWriteArrayList<Request>()
        val candidate = EchoPublisherManifest.parse(manifest())
        val downloader = downloader { request ->
            requests += request
            response(request, 302, ByteArray(0)).newBuilder().header("Location", "https://other.example/library.mfi").build()
        }
        val failure = runCatching {
            downloader.transfer(candidate, File(folder.root, "index.part"), AtomicFile(File(folder.root, "index.etag"))) {}
        }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertEquals(1, requests.size)
    }

    private fun manifest(version: String = "2026.11.1", url: String = approved): String =
        JSONObject().put("version", version).put("url", url).put("format", 2)
            .put("min_core", "1.1.0").put("sha256", MessageDigest.getInstance("SHA-256").digest(mfi).echoHex())
            .put("bytes", mfi.size).toString()

    private fun downloader(handler: (Request) -> Response) = EchoMelodyDownload(OkHttpClient.Builder()
        .followRedirects(false).addInterceptor { handler(it.request()) }.build())

    private fun response(request: Request, code: Int, payload: ByteArray, declaredBytes: Long = payload.size.toLong(),
        etag: String? = null, range: String? = null): Response {
        val body = if (declaredBytes == payload.size.toLong()) payload.toResponseBody() else object : ResponseBody() {
            private val buffer = Buffer().write(payload)
            override fun contentType() = "application/octet-stream".toMediaType()
            override fun contentLength() = declaredBytes
            override fun source() = buffer
        }
        return Response.Builder().request(request).code(code).message("fixture").protocol(Protocol.HTTP_1_1)
            .body(body).apply {
                etag?.let { header("ETag", it) }
                range?.let { header("Content-Range", it) }
            }.build()
    }
}
