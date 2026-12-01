package com.example.updater

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import com.example.BuildConfig
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

data class UpdateInfo(
    val versionName: String,
    val releaseTitle: String,
    val releaseNotes: String,
    val apkDownloadUrl: String,
    val apkFileName: String,
    val apkSizeBytes: Long = 0L,
    val publishedAt: String = "",
    val htmlUrl: String = "",
    val sha256: String? = null
)

sealed class UpdateStatus {
    object Idle : UpdateStatus()
    object Checking : UpdateStatus()
    data class UpdateAvailable(val updateInfo: UpdateInfo) : UpdateStatus()
    data class UpToDate(val currentVersion: String) : UpdateStatus()
    data class Downloading(
        val progressPercent: Int,
        val downloadId: Long,
        val updateInfo: UpdateInfo,
        val message: String = "Downloading Update",
        val downloadedBytes: Long = 0L,
        val totalBytes: Long = updateInfo.apkSizeBytes
    ) : UpdateStatus()
    data class ReadyToInstall(
        val apkFile: File,
        val updateInfo: UpdateInfo,
        val message: String = "Tap to complete installation"
    ) : UpdateStatus()
    data class Error(
        val message: String,
        val showNotice: Boolean = false,
        val retryInfo: UpdateInfo? = null
    ) : UpdateStatus()
}

/** The lifetime of a single transfer, including redirects. */
internal class UpdateDownloadRequest {
    private var call: Call? = null
    private var cancelled = false

    @Synchronized
    fun attach(next: Call) {
        if (cancelled) throw CancellationException("Update download cancelled.")
        call = next
    }

    fun cancel() {
        val activeCall = synchronized(this) {
            cancelled = true
            call.also { call = null }
        }
        activeCall?.cancel()
    }
}

object AppUpdateManager {
    private const val LATEST = "https://api.github.com/repos/rsrathore2196/WavTape/releases/latest"
    private const val LEGACY_LATEST = "https://api.github.com/repos/rsrathore2196/Xtreme-Player/releases/latest"
    private const val WEB_LATEST = "https://github.com/rsrathore2196/WavTape/releases/latest"
    private const val LEGACY_WEB_LATEST = "https://github.com/rsrathore2196/Xtreme-Player/releases/latest"
    private val assetPaths = listOf(
        "/rsrathore2196/WavTape/releases/download/",
        "/rsrathore2196/Xtreme-Player/releases/download/"
    )
    private val releaseTagPaths = listOf(
        "/rsrathore2196/WavTape/releases/tag/",
        "/rsrathore2196/Xtreme-Player/releases/tag/"
    )
    private val abiInAssetName = Regex("(?<![a-z0-9])(arm64-v8a|armeabi-v7a|x86_64|x86)(?![a-z0-9])", RegexOption.IGNORE_CASE)
    private const val MAX_AGE = 24 * 60 * 60 * 1000L
    private const val AUTO_RECHECK_INTERVAL_MS = 30 * 60 * 1000L
    private const val MAX_REDIRECTS = 6

    private class RateLimitedException(message: String) : IOException(message)

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    private val downloadClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val operations = Mutex()
    private val _updateStatus = MutableStateFlow<UpdateStatus>(UpdateStatus.Idle)
    val updateStatus = _updateStatus.asStateFlow()
    private val _isDismissedForSession = MutableStateFlow(false)
    val isDismissedForSession = _isDismissedForSession.asStateFlow()
    private val _downloadProgress = MutableStateFlow(0)
    val downloadProgress = _downloadProgress.asStateFlow()

    private var session: Session? = null
    private var initialized = false
    private var foreground = false
    private var downloadJob: Job? = null
    private var downloadRequest: UpdateDownloadRequest? = null
    private var checking: Job? = null
    private var foregroundLaunch: String? = null
    private var checkedLaunch: String? = null
    private var lastCheckCompletedAtMs: Long = 0L
    private var lastNotifiedVersion: String? = null
    private var checkListeners = UpdateCheckListeners()
    @Volatile private var manualCheckRequested = false
    private var installing = false

    private data class Session(
        val id: Long,
        val info: UpdateInfo,
        val name: String,
        val created: Long,
        val ready: Boolean = false,
        val installRequested: Boolean = true,
        val waitingPermission: Boolean = false
    )

    private fun JSONObject.optCleanString(key: String): String =
        if (isNull(key)) "" else optString(key, "").trim()

    private fun extractVersion(value: String): String? {
        val candidate = value.trim()
        if (candidate.isEmpty()) return null
        return Regex("""(?i)(?:^|[^0-9])v?(\d+(?:\.\d+)*)(?!\d)""").find(candidate)?.groupValues?.get(1)
    }

    fun dismissForSession() {
        _isDismissedForSession.value = true
    }

    fun showUpdatePopup() {
        _isDismissedForSession.value = false
    }

    private fun prefs(c: Context) = c.getSharedPreferences("apk_update_session_v2", Context.MODE_PRIVATE)
    private fun updatesDir(c: Context) = File(c.filesDir, "update_apks")
    private fun staged(c: Context, s: Session) = File(updatesDir(c), s.name)
    private fun partFile(c: Context, s: Session) = File(updatesDir(c), "${s.name}.part")

    internal fun validAsset(url: String): Boolean {
        val uri = Uri.parse(url)
        val path = uri.path.orEmpty()
        return uri.scheme.equals("https", ignoreCase = true) &&
            uri.host.equals("github.com", ignoreCase = true) &&
            uri.port == -1 &&
            uri.userInfo == null &&
            !path.contains("..") &&
            assetPaths.any { path.startsWith(it, ignoreCase = true) } &&
            uri.query == null &&
            uri.fragment == null
    }

    internal fun isTrustedDownloadRedirect(url: String): Boolean {
        val uri = Uri.parse(url)
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.userInfo != null) return false
        val host = uri.host?.lowercase().orEmpty()
        return host == "github.com" ||
            host.endsWith(".github.com") ||
            host == "githubusercontent.com" ||
            host.endsWith(".githubusercontent.com")
    }

    private fun infoJson(i: UpdateInfo) = JSONObject()
        .put("version", i.versionName)
        .put("title", i.releaseTitle)
        .put("notes", i.releaseNotes)
        .put("url", i.apkDownloadUrl)
        .put("asset", i.apkFileName)
        .put("size", i.apkSizeBytes)
        .put("published", i.publishedAt)
        .put("html", i.htmlUrl)
        .put("sha256", i.sha256.orEmpty())

    private suspend fun persist(c: Context, s: Session?) = withContext(Dispatchers.IO) {
        val editor = prefs(c).edit()
        if (s == null) {
            editor.remove("session")
        } else {
            editor.putString(
                "session",
                JSONObject()
                    .put("id", s.id)
                    .put("info", infoJson(s.info))
                    .put("name", s.name)
                    .put("created", s.created)
                    .put("ready", s.ready)
                    .put("requested", s.installRequested)
                    .put("permission", s.waitingPermission)
                    .toString()
            )
        }
        check(editor.commit()) { "Could not save update download state." }
    }

    private suspend fun restore(c: Context) {
        if (initialized) return
        initialized = true
        session = withContext(Dispatchers.IO) {
            prefs(c).getString("session", null)?.let { value ->
                try {
                    val j = JSONObject(value)
                    val i = j.getJSONObject("info")
                    val info = UpdateInfo(
                        versionName = i.getString("version"),
                        releaseTitle = i.getString("title"),
                        releaseNotes = i.getString("notes"),
                        apkDownloadUrl = i.getString("url"),
                        apkFileName = i.getString("asset"),
                        apkSizeBytes = i.getLong("size"),
                        publishedAt = i.optString("published"),
                        htmlUrl = i.optString("html"),
                        sha256 = i.optString("sha256").takeIf(String::isNotBlank)
                    )
                    val name = j.getString("name")
                    require(name.matches(Regex("xtreme-update-[a-f0-9-]+\\.apk")) && validAsset(info.apkDownloadUrl))
                    Session(
                        id = j.getLong("id"),
                        info = info,
                        name = name,
                        created = j.getLong("created"),
                        ready = j.optBoolean("ready"),
                        installRequested = j.optBoolean("requested"),
                        waitingPermission = j.optBoolean("permission")
                    )
                } catch (_: Exception) {
                    prefs(c).edit().remove("session").commit()
                    null
                }
            }
        }
    }

    private fun shouldAutoCheck(launchId: String): Boolean {
        if (checkedLaunch != launchId) return true
        val elapsed = runCatching { SystemClock.elapsedRealtime() - lastCheckCompletedAtMs }.getOrDefault(0L)
        return lastCheckCompletedAtMs > 0L &&
            elapsed >= AUTO_RECHECK_INTERVAL_MS &&
            _updateStatus.value !is UpdateStatus.Downloading &&
            _updateStatus.value !is UpdateStatus.ReadyToInstall
    }

    internal fun onForeground(context: Context, launchId: String, releaseLookup: () -> UpdateStatus = ::latestRelease) {
        foreground = true
        foregroundLaunch = launchId
        val app = context.applicationContext
        scope.launch {
            val isFreshLaunch = checkedLaunch != launchId
            operations.withLock {
                try {
                    restore(app)
                    if (session != null) {
                        val verificationMessage = inspectReadySession(app)
                        if (isFreshLaunch && _updateStatus.value is UpdateStatus.ReadyToInstall) {
                            _isDismissedForSession.value = false
                        }
                        resumeInstall(app, fromResume = true, verificationMessage = verificationMessage)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    fail(app, e.message ?: "Could not recover the update.")
                }
            }
            if (foreground && foregroundLaunch == launchId && shouldAutoCheck(launchId) && checking?.isActive != true) {
                startCheck(
                    context = app,
                    isManual = false,
                    onResult = null,
                    releaseLookup = releaseLookup,
                    showPopupIfAvailable = isFreshLaunch
                )
            }
        }
    }

    fun onBackground() {
        foreground = false
    }

    fun checkForUpdate(context: Context, isManual: Boolean = false, onResult: ((UpdateStatus) -> Unit)? = null) {
        startCheck(context, isManual, onResult, ::latestRelease, showPopupIfAvailable = isManual)
    }

    private fun startCheck(
        context: Context,
        isManual: Boolean,
        onResult: ((UpdateStatus) -> Unit)?,
        releaseLookup: () -> UpdateStatus,
        showPopupIfAvailable: Boolean = isManual
    ) {
        if (checking?.isActive == true) {
            if (isManual) {
                manualCheckRequested = true
                com.example.performance.BackgroundWorkCoordinator.admissionChanged()
            }
            checkListeners.add(isManual, onResult)
            return
        }
        manualCheckRequested = isManual
        val listeners = UpdateCheckListeners().also { it.add(isManual, onResult); checkListeners = it }
        val app = context.applicationContext
        checking = scope.launch {
            try {
                val recovering = operations.withLock {
                    restore(app)
                    val currentSession = session
                    if (currentSession != null) {
                        if (downloadJob?.isActive == true) {
                            checkedLaunch = foregroundLaunch
                            if (manualCheckRequested || showPopupIfAvailable) _isDismissedForSession.value = false
                            listeners.complete(_updateStatus.value)
                            true
                        } else if (currentSession.ready) {
                            try {
                                inspectReadySession(app, reverify = manualCheckRequested)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                // Clear a corrupt or incompatible staged APK so a fresh update check can run.
                                clear(app)
                                _downloadProgress.value = 0
                                _updateStatus.value = UpdateStatus.Idle
                            }
                            if (session != null) {
                                checkedLaunch = foregroundLaunch
                                if (manualCheckRequested || showPopupIfAvailable) _isDismissedForSession.value = false
                                listeners.complete(_updateStatus.value)
                                true
                            } else {
                                false
                            }
                        } else {
                            // Interrupted download from an earlier app process: clean up so check runs fresh.
                            clear(app)
                            false
                        }
                    } else {
                        false
                    }
                }
                if (recovering) return@launch

                // Prefer the first drawn frame without depending on a navigation
                // destination or a draw callback that may have been missed.
                if (!isManual && !manualCheckRequested) {
                    withTimeoutOrNull(350L) { com.example.performance.BackgroundWorkCoordinator.awaitFirstFrame() }
                }
                operations.withLock {
                    if (downloadJob?.isActive == true || session?.ready == true) {
                        if (manualCheckRequested || showPopupIfAvailable) _isDismissedForSession.value = false
                        listeners.complete(_updateStatus.value)
                        return@withLock
                    }
                    _updateStatus.value = UpdateStatus.Checking
                    val result = withContext(Dispatchers.IO) { releaseLookup() }
                    val newlyForegrounded = foreground && foregroundLaunch != checkedLaunch
                    if (result is UpdateStatus.UpdateAvailable || result is UpdateStatus.UpToDate) {
                        checkedLaunch = foregroundLaunch
                        lastCheckCompletedAtMs = runCatching { SystemClock.elapsedRealtime() }.getOrDefault(0L)
                    }
                    if (result is UpdateStatus.UpdateAvailable) {
                        val isNewVersion = lastNotifiedVersion != result.updateInfo.versionName
                        lastNotifiedVersion = result.updateInfo.versionName
                        if (manualCheckRequested || showPopupIfAvailable || newlyForegrounded || isNewVersion) {
                            _isDismissedForSession.value = false
                        }
                    }
                    _updateStatus.value = result
                    listeners.complete(result)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val error = UpdateStatus.Error(
                    message = friendlyErrorMessage(e, "Could not check for updates."),
                    showNotice = listeners.needsManualErrorNotice()
                )
                _updateStatus.value = error
                if (error.showNotice) {
                    _isDismissedForSession.value = false
                }
                listeners.complete(error)
            }
        }
    }

    internal fun friendlyErrorMessage(error: Exception, fallback: String): String = when (error) {
        is java.net.UnknownHostException,
        is java.net.ConnectException -> "No internet connection. Please check your network and try again."
        is java.net.SocketTimeoutException -> "Update server timed out. Please try again."
        is javax.net.ssl.SSLException -> "Secure connection to the update server failed. Please try again."
        else -> error.message?.takeIf { it.isNotBlank() } ?: fallback
    }

    private fun get(url: String, maxBytes: Long = 2_000_000, allowNotFound: Boolean = false): String? =
        client.newCall(
            Request.Builder()
                .url(url)
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", "WavTape-Android/${BuildConfig.VERSION_NAME}")
                .build()
        ).execute().use { response ->
            if (allowNotFound && response.code == 404) return null
            if (!response.isSuccessful) {
                throw when (response.code) {
                    403, 429 -> RateLimitedException("Update server rate limit reached. Please try again later.")
                    else -> IOException("Update server returned HTTP ${response.code}.")
                }
            }
            val body = response.body ?: throw IOException("Empty update response.")
            val buffer = okio.Buffer()
            var total = 0L
            while (total <= maxBytes) {
                val count = body.source().read(buffer, minOf(8192L, maxBytes + 1 - total))
                if (count < 0) break
                total += count
            }
            require(total <= maxBytes) { "Update metadata exceeds the allowed size." }
            buffer.readUtf8()
        }

    private fun fetchValidatedText(url: String, maxBytes: Long): String {
        openValidatedDownloadResponse(url).use { response ->
            val body = response.body ?: throw IOException("Empty release checksum file.")
            val buffer = okio.Buffer()
            var total = 0L
            while (total <= maxBytes) {
                val count = body.source().read(buffer, minOf(8192L, maxBytes + 1 - total))
                if (count < 0) break
                total += count
            }
            require(total <= maxBytes) { "Release checksum file exceeds the allowed size." }
            return buffer.readUtf8()
        }
    }

    private fun latestRelease(): UpdateStatus {
        val raw = try {
            get(LATEST, allowNotFound = true)
                ?: get(LEGACY_LATEST, allowNotFound = true)
        } catch (rateLimited: RateLimitedException) {
            return latestReleaseFromWebFallback() ?: throw rateLimited
        } ?: return UpdateStatus.UpToDate(BuildConfig.VERSION_NAME)
        return parseReleaseJson(
            rawJson = raw,
            currentVersion = BuildConfig.VERSION_NAME,
            supportedAbis = Build.SUPPORTED_ABIS,
            fetchSidecar = { url ->
                require(validAsset(url)) { "Untrusted release checksum URL." }
                fetchValidatedText(url, maxBytes = 128_000)
            }
        )
    }

    private fun latestReleaseFromWebFallback(
        currentVersion: String = BuildConfig.VERSION_NAME,
        supportedAbis: Array<String> = Build.SUPPORTED_ABIS
    ): UpdateStatus? {
        val resolvedTagUrl = resolveLatestReleaseTagUrl(WEB_LATEST)
            ?: resolveLatestReleaseTagUrl(LEGACY_WEB_LATEST)
            ?: return null
        val uri = Uri.parse(resolvedTagUrl)
        val path = uri.path.orEmpty()
        val matchingPrefix = releaseTagPaths.firstOrNull { path.startsWith(it, ignoreCase = true) } ?: return null
        val encodedTag = path.substring(matchingPrefix.length).trim('/').takeIf { it.isNotEmpty() && !it.contains('/') }
            ?: return null
        val decodedTag = Uri.decode(encodedTag)
        val version = extractVersion(decodedTag) ?: return UpdateStatus.UpToDate(currentVersion)
        if (!isNewerVersion(version, currentVersion)) {
            return UpdateStatus.UpToDate(currentVersion)
        }
        val repoPrefix = matchingPrefix.removeSuffix("tag/")
        val expandedAssetsUrl = "https://github.com${repoPrefix}expanded_assets/$encodedTag"
        val html = fetchWebText(expandedAssetsUrl, maxBytes = 1_000_000) ?: return null
        val selected = selectApkFromExpandedAssetsHtml(html, supportedAbis) ?: return null
        val sizeBytes = fetchValidatedContentLength(selected.second)
        if (sizeBytes <= 0L) return null
        return UpdateStatus.UpdateAvailable(
            UpdateInfo(
                versionName = version,
                releaseTitle = "WavTape $version",
                releaseNotes = "",
                apkDownloadUrl = selected.second,
                apkFileName = selected.first,
                apkSizeBytes = sizeBytes,
                publishedAt = "",
                htmlUrl = resolvedTagUrl,
                sha256 = null
            )
        )
    }

    private fun resolveLatestReleaseTagUrl(latestWebUrl: String): String? {
        downloadClient.newCall(
            Request.Builder()
                .url(latestWebUrl)
                .header("User-Agent", "WavTape-Android/${BuildConfig.VERSION_NAME}")
                .header("Accept", "text/html")
                .build()
        ).execute().use { response ->
            if (response.code !in listOf(301, 302, 303, 307, 308)) return null
            val location = response.header("Location") ?: return null
            val resolved = response.request.url.resolve(location)?.toString() ?: return null
            val uri = Uri.parse(resolved)
            val path = uri.path.orEmpty()
            return if (uri.scheme.equals("https", ignoreCase = true) &&
                uri.host.equals("github.com", ignoreCase = true) &&
                uri.port == -1 &&
                uri.userInfo == null &&
                releaseTagPaths.any { path.startsWith(it, ignoreCase = true) }
            ) resolved else null
        }
    }

    private fun fetchWebText(url: String, maxBytes: Long): String? =
        client.newCall(
            Request.Builder()
                .url(url)
                .header("User-Agent", "WavTape-Android/${BuildConfig.VERSION_NAME}")
                .header("Accept", "text/html")
                .build()
        ).execute().use { response ->
            if (!response.isSuccessful) return null
            val body = response.body ?: return null
            val buffer = okio.Buffer()
            var total = 0L
            while (total <= maxBytes) {
                val count = body.source().read(buffer, minOf(8192L, maxBytes + 1 - total))
                if (count < 0) break
                total += count
            }
            if (total > maxBytes) return null
            buffer.readUtf8()
        }

    internal fun selectApkFromExpandedAssetsHtml(
        html: String,
        supportedAbis: Array<String> = Build.SUPPORTED_ABIS
    ): Pair<String, String>? {
        val hrefRegex = Regex("""href=["']([^"']+\.apk)["']""", RegexOption.IGNORE_CASE)
        val candidates = hrefRegex.findAll(html).mapNotNull { match ->
            val rawHref = match.groupValues[1].trim()
            val fullUrl = when {
                rawHref.startsWith("/") -> "https://github.com$rawHref"
                rawHref.startsWith("https://", ignoreCase = true) -> rawHref
                else -> return@mapNotNull null
            }
            if (!validAsset(fullUrl)) return@mapNotNull null
            val fileName = Uri.parse(fullUrl).lastPathSegment?.takeIf { it.endsWith(".apk", ignoreCase = true) }
                ?: return@mapNotNull null
            fileName to fullUrl
        }.distinctBy { it.second }.toList()
        if (candidates.isEmpty()) return null
        val byAbi = candidates.groupBy { abiInAssetName.find(it.first)?.value?.lowercase(Locale.ROOT) }
        val generic = byAbi[null].orEmpty()
        return generic.firstOrNull { it.first.contains("universal", ignoreCase = true) }
            ?: generic.singleOrNull()?.takeIf { candidates.size == 1 }
            ?: supportedAbis.firstNotNullOfOrNull { abi ->
                val matches = byAbi[abi.lowercase(Locale.ROOT)].orEmpty()
                matches.singleOrNull() ?: matches.singleOrNull { !it.first.contains("debug", ignoreCase = true) }
            }
            ?: generic.singleOrNull { !it.first.contains("debug", ignoreCase = true) }
            ?: generic.firstOrNull { !it.first.contains("debug", ignoreCase = true) && it.first.contains("release", ignoreCase = true) }
            ?: generic.firstOrNull { !it.first.contains("debug", ignoreCase = true) }
    }

    private fun fetchValidatedContentLength(initialUrl: String): Long {
        var currentUrl = initialUrl
        if (!validAsset(currentUrl)) return -1L
        repeat(MAX_REDIRECTS + 1) {
            downloadClient.newCall(
                Request.Builder()
                    .url(currentUrl)
                    .head()
                    .header("User-Agent", "WavTape-Android/${BuildConfig.VERSION_NAME}")
                    .header("Accept", "application/octet-stream")
                    .header("Accept-Encoding", "identity")
                    .build()
            ).execute().use { response ->
                if (response.code in listOf(301, 302, 303, 307, 308)) {
                    val location = response.header("Location") ?: return -1L
                    val resolved = response.request.url.resolve(location)?.toString() ?: return -1L
                    if (!isTrustedDownloadRedirect(resolved)) return -1L
                    currentUrl = resolved
                } else {
                    if (!response.isSuccessful) return -1L
                    return response.header("Content-Length")?.toLongOrNull() ?: -1L
                }
            }
        }
        return -1L
    }

    internal fun parseReleaseJson(
        rawJson: String,
        currentVersion: String = BuildConfig.VERSION_NAME,
        supportedAbis: Array<String> = Build.SUPPORTED_ABIS,
        fetchSidecar: ((String) -> String)? = null
    ): UpdateStatus {
        val json = JSONObject(rawJson)
        if (json.optBoolean("draft") || json.optBoolean("prerelease")) {
            return UpdateStatus.UpToDate(currentVersion)
        }
        val version = extractVersion(json.optCleanString("tag_name"))
            ?: extractVersion(json.optCleanString("name"))
            ?: return UpdateStatus.UpToDate(currentVersion)
        if (!isNewerVersion(version, currentVersion)) {
            return UpdateStatus.UpToDate(currentVersion)
        }

        val array = json.optJSONArray("assets")
        val assets = (0 until (array?.length() ?: 0)).mapNotNull { array?.optJSONObject(it) }
        val allowedTypes = setOf(
            "application/vnd.android.package-archive",
            "application/x-android-package-archive",
            "application/octet-stream",
            "binary/octet-stream",
            "application/zip",
            ""
        )
        val apks = assets.filter { a ->
            val assetName = a.optCleanString("name")
            val downloadUrl = a.optCleanString("browser_download_url")
            val state = a.optCleanString("state")
            val mime = a.optCleanString("content_type").substringBefore(';').trim().lowercase(Locale.ROOT)
            assetName.endsWith(".apk", ignoreCase = true) &&
                validAsset(downloadUrl) &&
                Uri.parse(downloadUrl).lastPathSegment.orEmpty().endsWith(".apk", ignoreCase = true) &&
                a.optLong("size") > 0L &&
                (state.isEmpty() || state == "uploaded") &&
                mime in allowedTypes
        }

        val byAbi = apks.groupBy { abiInAssetName.find(it.optCleanString("name"))?.value?.lowercase(Locale.ROOT) }
        val generic = byAbi[null].orEmpty()
        val apk = generic.firstOrNull { it.optCleanString("name").contains("universal", ignoreCase = true) }
            ?: generic.singleOrNull()?.takeIf { apks.size == 1 }
            ?: supportedAbis.firstNotNullOfOrNull { abi ->
                val matches = byAbi[abi.lowercase(Locale.ROOT)].orEmpty()
                matches.singleOrNull() ?: matches.singleOrNull { !it.optCleanString("name").contains("debug", ignoreCase = true) }
            }
            ?: generic.singleOrNull { !it.optCleanString("name").contains("debug", ignoreCase = true) }
            ?: generic.firstOrNull {
                val n = it.optCleanString("name")
                !n.contains("debug", ignoreCase = true) && n.contains("release", ignoreCase = true)
            }
            ?: generic.firstOrNull { !it.optCleanString("name").contains("debug", ignoreCase = true) }
            ?: throw IOException("This release has no compatible APK asset.")

        val name = apk.optCleanString("name")
        val digest = apk.optCleanString("digest")
            .takeIf { it.startsWith("sha256:", ignoreCase = true) }
            ?.substringAfter(':')
            ?.lowercase(Locale.ROOT)
        if (digest != null) {
            require(digest.matches(Regex("[a-f0-9]{64}"))) { "The release SHA-256 is malformed." }
        }

        val sidecar = assets.firstOrNull {
            it.optCleanString("name").equals("$name.sha256", ignoreCase = true) ||
                it.optCleanString("name").equals("$name.sha256sum", ignoreCase = true)
        } ?: assets.firstOrNull {
            it.optCleanString("name").lowercase(Locale.ROOT) in setOf("sha256sums", "sha256sums.txt", "checksums.txt")
        }

        val checksum = digest ?: sidecar?.let { asset ->
            val url = asset.optCleanString("browser_download_url")
            val content = fetchSidecar?.invoke(url) ?: return@let null
            val matches = content.lineSequence().mapNotNull { line ->
                val trimmed = line.trim()
                val m = Regex("^([a-fA-F0-9]{64})\\s+\\*?(.+?)\\s*$").matchEntire(trimmed)
                val bsd = Regex("^SHA256 \\((.+)\\) = ([a-fA-F0-9]{64})$", RegexOption.IGNORE_CASE).matchEntire(trimmed)
                when {
                    m != null && m.groupValues[2].removePrefix("./") == name -> m.groupValues[1].lowercase(Locale.ROOT)
                    bsd != null && bsd.groupValues[1] == name -> bsd.groupValues[2].lowercase(Locale.ROOT)
                    asset.optCleanString("name").startsWith("$name.", ignoreCase = true) &&
                        trimmed.matches(Regex("[a-fA-F0-9]{64}")) -> trimmed.lowercase(Locale.ROOT)
                    else -> null
                }
            }.distinct().toList()
            matches.singleOrNull() ?: throw IOException("No unique SHA-256 for this APK in the published checksum file.")
        }

        val releaseBody = json.optCleanString("body")
        val notesChecksum = if (checksum == null && apks.size == 1) {
            Regex("(?i)SHA[- ]?256\\s*[:=]\\s*`?([a-f0-9]{64})(?![a-f0-9])")
                .findAll(releaseBody)
                .map { it.groupValues[1].lowercase(Locale.ROOT) }
                .distinct()
                .toList()
                .singleOrNull()
        } else null

        return UpdateStatus.UpdateAvailable(
            UpdateInfo(
                versionName = version,
                releaseTitle = json.optCleanString("name").ifBlank { version },
                releaseNotes = releaseBody,
                apkDownloadUrl = apk.optCleanString("browser_download_url"),
                apkFileName = name,
                apkSizeBytes = apk.optLong("size"),
                publishedAt = json.optCleanString("published_at"),
                htmlUrl = json.optCleanString("html_url"),
                sha256 = checksum ?: notesChecksum
            )
        )
    }

    fun isNewerVersion(remoteVersion: String, localVersion: String): Boolean {
        fun parts(v: String): List<Long>? {
            val numeric = extractVersion(v) ?: return null
            return numeric.split('.').map { it.toLongOrNull() ?: return null }
        }
        val remote = parts(remoteVersion) ?: return false
        val local = parts(localVersion) ?: return false
        for (index in 0 until maxOf(remote.size, local.size)) {
            val comparison = remote.getOrElse(index) { 0L }.compareTo(local.getOrElse(index) { 0L })
            if (comparison != 0) return comparison > 0
        }
        return false
    }

    fun downloadAndInstallUpdate(context: Context, updateInfo: UpdateInfo) {
        val app = context.applicationContext
        foreground = true
        scope.launch {
            operations.withLock {
                try {
                    restore(app)
                    if (downloadJob?.isActive == true) {
                        _isDismissedForSession.value = false
                        return@withLock
                    }
                    val existing = session
                    if (existing != null && existing.ready && existing.info == updateInfo) {
                        val verificationMessage = inspectReadySession(app)
                        if (session?.ready == true) {
                            session = session?.copy(installRequested = true)
                            persist(app, session)
                            _isDismissedForSession.value = false
                            resumeInstall(app, verificationMessage = verificationMessage)
                            return@withLock
                        }
                    } else if (existing != null) {
                        clear(app)
                    }

                    val allowedInfo = (_updateStatus.value as? UpdateStatus.UpdateAvailable)?.updateInfo
                        ?: (_updateStatus.value as? UpdateStatus.Error)?.retryInfo
                    require(allowedInfo == updateInfo) { "Check for this update again before downloading." }
                    require(
                        validAsset(updateInfo.apkDownloadUrl) &&
                            updateInfo.apkFileName.endsWith(".apk", ignoreCase = true) &&
                            updateInfo.apkSizeBytes > 0L
                    ) { "Invalid release APK." }

                    _isDismissedForSession.value = false
                    val downloadId = System.currentTimeMillis()
                    val newSession = Session(
                        id = downloadId,
                        info = updateInfo,
                        name = "xtreme-update-${UUID.randomUUID()}.apk",
                        created = downloadId,
                        ready = false,
                        installRequested = true,
                        waitingPermission = false
                    )
                    // Stage and clean up under the operation lock before a worker
                    // is launched. Only this session's files are touched afterward.
                    withContext(Dispatchers.IO) {
                        val dir = updatesDir(app)
                        check(dir.mkdirs() || dir.isDirectory) { "Update storage is unavailable." }
                        dir.listFiles()?.forEach { existing ->
                            if (existing.name.startsWith("xtreme-update-")) runCatching { existing.delete() }
                        }
                    }
                    session = newSession
                    persist(app, newSession)
                    _downloadProgress.value = 0
                    _updateStatus.value = UpdateStatus.Downloading(
                        progressPercent = 0,
                        downloadId = downloadId,
                        updateInfo = updateInfo,
                        message = "Connecting to download server...",
                        downloadedBytes = 0L,
                        totalBytes = updateInfo.apkSizeBytes
                    )

                    val request = UpdateDownloadRequest()
                    downloadRequest = request
                    downloadJob = scope.launch {
                        runStreamingDownload(app, newSession, request)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    fail(app, e.message ?: "Could not start the download.", retryInfo = updateInfo)
                }
            }
        }
    }

    fun cancelDownload(context: Context) {
        val app = context.applicationContext
        scope.launch {
            operations.withLock {
                val pending = session?.takeUnless { it.ready } ?: return@withLock
                try {
                    clear(app)
                    _downloadProgress.value = 0
                    _updateStatus.value = UpdateStatus.UpdateAvailable(pending.info)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    fail(app, e.message ?: "Could not cancel the update download.", retryInfo = pending.info)
                }
            }
        }
    }

    private suspend fun publishDownloadProgress(active: Session, status: UpdateStatus.Downloading) =
        withContext(Dispatchers.Main.immediate) {
            if (session?.name == active.name) {
                _downloadProgress.value = status.progressPercent
                _updateStatus.value = status
            }
        }

    private suspend fun runStreamingDownload(app: Context, activeSession: Session, request: UpdateDownloadRequest) {
        val info = activeSession.info
        try {
            val message = withContext(Dispatchers.IO) {
                val tempFile = partFile(app, activeSession)
                val finalFile = staged(app, activeSession)

                val currentJob = currentCoroutineContext()[Job]
                openValidatedDownloadResponse(
                    initialUrl = info.apkDownloadUrl,
                    downloadRequest = request,
                    ensureNotCancelled = { currentJob?.ensureActive() }
                ).use { response ->
                    val body = response.body ?: throw IOException("Empty APK download response.")
                    val contentLength = body.contentLength()
                    val expectedTotal = when {
                        contentLength > 0L -> contentLength
                        info.apkSizeBytes > 0L -> info.apkSizeBytes
                        else -> -1L
                    }
                    if (info.apkSizeBytes > 0L && contentLength > 0L && contentLength != info.apkSizeBytes) {
                        throw IOException("The APK file size does not match the release.")
                    }

                    streamResponseToFile(
                        input = body.byteStream(),
                        targetFile = tempFile,
                        expectedSizeBytes = info.apkSizeBytes,
                        reportedTotalBytes = expectedTotal,
                        onProgress = { percent, downloaded, total ->
                            publishDownloadProgress(
                                activeSession,
                                UpdateStatus.Downloading(
                                    progressPercent = percent,
                                    downloadId = activeSession.id,
                                    updateInfo = info,
                                    message = "Downloading update...",
                                    downloadedBytes = downloaded,
                                    totalBytes = total
                                )
                            )
                        }
                    )
                }

                currentCoroutineContext().ensureActive()
                if (finalFile.exists()) finalFile.delete()
                if (!tempFile.renameTo(finalFile)) {
                    tempFile.copyTo(finalFile, overwrite = true)
                    tempFile.delete()
                }

                publishDownloadProgress(activeSession, UpdateStatus.Downloading(
                    progressPercent = 99,
                    downloadId = activeSession.id,
                    updateInfo = info,
                    message = "Verifying APK integrity...",
                    downloadedBytes = finalFile.length(),
                    totalBytes = finalFile.length()
                ))

                ApkVerifier.verify(app, finalFile, info)
            }

            operations.withLock {
                if (session?.name != activeSession.name) return@withLock
                val completed = activeSession.copy(ready = true)
                session = completed
                persist(app, completed)
                downloadJob = null
                downloadRequest = null
                _downloadProgress.value = 100
                _isDismissedForSession.value = false
                _updateStatus.value = UpdateStatus.ReadyToInstall(staged(app, completed), info, message)
                resumeInstall(app, verificationMessage = message)
            }
        } catch (e: CancellationException) {
            withContext(Dispatchers.IO + NonCancellable) {
                runCatching { partFile(app, activeSession).delete() }
                runCatching { staged(app, activeSession).delete() }
            }
            throw e
        } catch (e: ObsoleteApk) {
            operations.withLock {
                if (session?.name != activeSession.name) return@withLock
                clear(app)
                _downloadProgress.value = 0
                _updateStatus.value = UpdateStatus.UpToDate(BuildConfig.VERSION_NAME)
            }
        } catch (e: IOException) {
            if (!currentCoroutineContext().isActive) {
                withContext(Dispatchers.IO + NonCancellable) {
                    runCatching { partFile(app, activeSession).delete() }
                    runCatching { staged(app, activeSession).delete() }
                }
                throw CancellationException("Update download cancelled.", e)
            }
            operations.withLock {
                if (session?.name == activeSession.name) {
                    downloadJob = null
                    fail(app, friendlyErrorMessage(e, "Update download failed. Please retry."), retryInfo = info)
                }
            }
        } catch (e: Exception) {
            operations.withLock {
                if (session?.name == activeSession.name) {
                    downloadJob = null
                    fail(app, friendlyErrorMessage(e, "Update download failed. Please retry."), retryInfo = info)
                }
            }
        }
    }

    internal suspend fun streamResponseToFile(
        input: java.io.InputStream,
        targetFile: File,
        expectedSizeBytes: Long,
        reportedTotalBytes: Long,
        onProgress: suspend (percent: Int, downloadedBytes: Long, totalBytes: Long) -> Unit
    ): Long {
        var downloaded = 0L
        var lastReportTime = 0L
        var lastPercent = -1
        val buffer = ByteArray(64 * 1024)

        FileOutputStream(targetFile).use { output ->
            input.use { stream ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = stream.read(buffer)
                    currentCoroutineContext().ensureActive()
                    if (read < 0) break
                    if (expectedSizeBytes > 0L && read > expectedSizeBytes - downloaded) {
                        throw IOException("The APK download exceeded the expected release size.")
                    }
                    output.write(buffer, 0, read)
                    downloaded += read

                    val percent = if (reportedTotalBytes > 0L) {
                        ((downloaded.toDouble() / reportedTotalBytes) * 100.0).toInt().coerceIn(0, 99)
                    } else {
                        0
                    }
                    val now = System.currentTimeMillis()
                    if (percent != lastPercent || now - lastReportTime >= 150L) {
                        lastPercent = percent
                        lastReportTime = now
                        onProgress(
                            percent,
                            downloaded,
                            if (reportedTotalBytes > 0L) reportedTotalBytes else downloaded
                        )
                    }
                }
                output.flush()
            }
        }

        require(downloaded > 0L && (expectedSizeBytes <= 0L || downloaded == expectedSizeBytes) &&
            (reportedTotalBytes <= 0L || downloaded == reportedTotalBytes)) {
            "The APK download was interrupted before completing."
        }
        return downloaded
    }

    private fun openValidatedDownloadResponse(
        initialUrl: String,
        downloadRequest: UpdateDownloadRequest? = null,
        ensureNotCancelled: () -> Unit = {}
    ): Response {
        var currentUrl = initialUrl
        require(validAsset(currentUrl)) { "Untrusted APK download URL." }

        repeat(MAX_REDIRECTS + 1) {
            ensureNotCancelled()
            val call = downloadClient.newCall(
                Request.Builder()
                    .url(currentUrl)
                    .header("User-Agent", "WavTape-Android/${BuildConfig.VERSION_NAME}")
                    .header("Accept", "application/octet-stream")
                    .header("Accept-Encoding", "identity")
                    .build()
            )
            downloadRequest?.attach(call)
            val response = call.execute()

            if (response.code in listOf(301, 302, 303, 307, 308)) {
                val location = response.header("Location")
                response.close()
                if (location.isNullOrBlank()) {
                    throw IOException("Update server returned an empty redirect.")
                }
                val resolved = response.request.url.resolve(location)?.toString()
                    ?: throw IOException("Invalid update redirect URL.")
                require(isTrustedDownloadRedirect(resolved)) { "Blocked redirect to untrusted host." }
                currentUrl = resolved
            } else {
                if (!response.isSuccessful) {
                    val code = response.code
                    response.close()
                    throw IOException(
                        when (code) {
                            403, 429 -> "Download server rate limit reached. Please try again later."
                            404 -> "The release APK file was not found on the server."
                            else -> "Update download failed (HTTP $code). Please retry."
                        }
                    )
                }
                return response
            }
        }
        throw IOException("Too many redirects while downloading update.")
    }

    private suspend fun inspectReadySession(app: Context, reverify: Boolean = false): String? {
        val s = session ?: return null
        if (!s.ready) {
            if (downloadJob?.isActive != true) {
                clear(app)
            }
            return null
        }
        if (System.currentTimeMillis() - s.created > MAX_AGE) {
            clear(app)
            _updateStatus.value = UpdateStatus.Idle
            return null
        }
        val file = staged(app, s)
        val fileSize = withContext(Dispatchers.IO) { file.takeIf { it.isFile }?.length() }
        if (fileSize == null) {
            clear(app)
            _updateStatus.value = UpdateStatus.Idle
            return null
        }
        // A previously verified file can still be truncated before the user installs it.
        require(fileSize > 0L && fileSize == s.info.apkSizeBytes) {
            "The APK size does not match the release. Download it again."
        }
        if (reverify || _updateStatus.value !is UpdateStatus.ReadyToInstall) {
            try {
                val message = withContext(Dispatchers.IO) { ApkVerifier.verify(app, file, s.info) }
                _downloadProgress.value = 100
                _updateStatus.value = UpdateStatus.ReadyToInstall(file, s.info, message)
                return message
            } catch (_: ObsoleteApk) {
                clear(app)
                _downloadProgress.value = 0
                _updateStatus.value = UpdateStatus.UpToDate(BuildConfig.VERSION_NAME)
            }
        }
        return null
    }

    private suspend fun clear(app: Context) {
        val old = session
        session = null
        downloadRequest?.cancel()
        downloadRequest = null
        val job = downloadJob
        downloadJob = null
        if (job != null && job != currentCoroutineContext()[Job]) {
            job.cancel()
        }
        withContext(Dispatchers.IO + NonCancellable) {
            if (old != null) {
                runCatching { partFile(app, old).delete() }
                runCatching { staged(app, old).delete() }
            }
            persist(app, null)
        }
    }

    private suspend fun fail(app: Context, message: String, retryInfo: UpdateInfo? = null) {
        try {
            clear(app)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // State still reports failure if storage is full.
        }
        _updateStatus.value = UpdateStatus.Error(message, showNotice = true, retryInfo = retryInfo)
        _isDismissedForSession.value = false
        _downloadProgress.value = 0
        if (foreground) {
            Toast.makeText(app, message, Toast.LENGTH_LONG).show()
        }
    }

    fun installDownloadedApk(context: Context, apkFile: File) {
        val app = context.applicationContext
        foreground = true
        if (installing) return
        installing = true
        scope.launch {
            operations.withLock {
                try {
                    restore(app)
                    val s = session ?: throw IOException("Check for an update before installing.")
                    withContext(Dispatchers.IO) {
                        require(s.ready && apkFile.canonicalFile == staged(app, s).canonicalFile) {
                            "Only a verified downloaded update can be installed."
                        }
                    }
                    session = s.copy(installRequested = true)
                    persist(app, session)
                    resumeInstall(app)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    fail(app, e.message ?: "Could not launch installation.", retryInfo = session?.info)
                } finally {
                    installing = false
                }
            }
        }
    }

    private suspend fun resumeInstall(app: Context, fromResume: Boolean = false, verificationMessage: String? = null) {
        var s = session ?: return
        if (!foreground || !s.ready || !s.installRequested) return
        if (s.waitingPermission && !fromResume) return
        val file = staged(app, s)
        val message = try {
            verificationMessage ?: withContext(Dispatchers.IO) { ApkVerifier.verify(app, file, s.info) }
        } catch (_: ObsoleteApk) {
            clear(app)
            _downloadProgress.value = 0
            _updateStatus.value = UpdateStatus.UpToDate(BuildConfig.VERSION_NAME)
            return
        }
        if (!foreground) return

        if (Build.VERSION.SDK_INT >= 26 && !app.packageManager.canRequestPackageInstalls()) {
            if (s.waitingPermission) {
                s = s.copy(installRequested = false, waitingPermission = false)
                session = s
                persist(app, s)
                _isDismissedForSession.value = false
                _updateStatus.value = UpdateStatus.ReadyToInstall(
                    file,
                    s.info,
                    "Install permission was not granted. Tap Install to allow it."
                )
                return
            }
            s = s.copy(waitingPermission = true)
            session = s
            persist(app, s)
            _isDismissedForSession.value = false
            _updateStatus.value = UpdateStatus.ReadyToInstall(
                file,
                s.info,
                "Allow app installations in Settings, then return to continue."
            )
            val permIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${app.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                app.startActivity(permIntent)
            } catch (_: ActivityNotFoundException) {
                s = s.copy(installRequested = false, waitingPermission = false)
                session = s
                persist(app, s)
                _isDismissedForSession.value = false
                _updateStatus.value = UpdateStatus.ReadyToInstall(
                    file,
                    s.info,
                    "Enable 'Install unknown apps' for WavTape in Settings, then tap Install."
                )
            } catch (_: SecurityException) {
                s = s.copy(installRequested = false, waitingPermission = false)
                session = s
                persist(app, s)
                _isDismissedForSession.value = false
                _updateStatus.value = UpdateStatus.ReadyToInstall(
                    file,
                    s.info,
                    "Enable 'Install unknown apps' for WavTape in Settings, then tap Install."
                )
            }
            return
        }

        // Clear the request before opening Android so cancel/back cannot produce an install loop.
        s = s.copy(installRequested = false, waitingPermission = false)
        session = s
        persist(app, s)
        _updateStatus.value = UpdateStatus.ReadyToInstall(file, s.info, message)

        val uri = withContext(Dispatchers.IO) {
            FileProvider.getUriForFile(app, "${app.packageName}.provider", file)
        }
        val installIntent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .apply { clipData = ClipData.newRawUri("App update", uri) }
        try {
            app.startActivity(installIntent)
        } catch (_: ActivityNotFoundException) {
            _isDismissedForSession.value = false
            _updateStatus.value = UpdateStatus.ReadyToInstall(
                file,
                s.info,
                "No Android package installer was found to open this update."
            )
        } catch (_: SecurityException) {
            _isDismissedForSession.value = false
            _updateStatus.value = UpdateStatus.ReadyToInstall(
                file,
                s.info,
                "Installation was blocked by Android. Tap Install Update to try again."
            )
        }
    }
}
