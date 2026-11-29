package com.example.connections

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import androidx.webkit.WebStorageCompat
import androidx.webkit.WebViewFeature
import com.example.data.local.AppThemeMode
import com.example.data.local.ThemePreferences
import com.example.data.remote.YouTubeAudioStreamService
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

internal object ConnectionHosts {
    fun allowed(url: String, provider: String): Boolean = runCatching {
        val uri = java.net.URI(url)
        if (uri.scheme != "https" || uri.rawUserInfo != null || uri.port !in setOf(-1, 443)) return@runCatching false
        val host = uri.host?.lowercase() ?: return@runCatching false
        val domains = if (provider == "youtube") listOf("youtube.com", "google.com", "gstatic.com", "googleusercontent.com")
            else listOf("spotify.com", "scdn.co", "google.com", "gstatic.com", "facebook.com", "apple.com")
        domains.any { host == it || host.endsWith(".$it") }
    }.getOrDefault(false)
}

/** A separate window avoids recording a WebView inside a glass backdrop layer. */
class ConnectionLoginActivity : ComponentActivity() {
    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val provider = intent.getStringExtra("provider")?.takeIf { it == "youtube" || it == "spotify" } ?: run { finish(); return }
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (!ConnectionBrowserProfile.isSupported()) {
            setContent {
                ConnectionActivityTheme(this) {
                    Surface(Modifier.fillMaxSize(), color = LocalAppColors.current.scaffoldBackground) {
                        Column(
                            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(24.dp),
                            verticalArrangement = Arrangement.Center
                        ) {
                            Text(
                                "Update Android System WebView to connect an account.",
                                style = MaterialTheme.typography.titleLarge,
                                color = LocalAppColors.current.textPrimary
                            )
                            Spacer(Modifier.height(12.dp))
                            TextButton(onClick = {
                                startActivity(android.content.Intent(
                                    android.content.Intent.ACTION_VIEW,
                                    Uri.parse("https://play.google.com/store/apps/details?id=com.google.android.webview")
                                ))
                            }) { Text("Update WebView") }
                            TextButton(onClick = { finish() }) { Text("Close") }
                        }
                    }
                }
            }
            return
        }
        val manageYouTube = provider == "youtube" && intent.getBooleanExtra("manage", false)
        val startUrl = if (provider == "youtube") youTubeSignInStart(manageYouTube)
            else "https://accounts.spotify.com/login?continue=https%3A%2F%2Fopen.spotify.com%2F"
        setContent {
            ConnectionActivityTheme(this) {
                val appColors = LocalAppColors.current
                var view by remember { mutableStateOf<WebView?>(null) }
                var status by remember { mutableStateOf("Sign in on the service’s secure website.") }
                var saving by remember { mutableStateOf(false) }
                var youtubeCompleted by remember { mutableStateOf(false) }
                var pendingSpotify by remember { mutableStateOf<SpotifyConnection?>(null) }
                var pageUrl by remember { mutableStateOf("") }
                var pageRevealed by remember { mutableStateOf(false) }
                var youtubeNavigation by remember { mutableIntStateOf(0) }
                var youtubeLoadFailed by remember { mutableStateOf(false) }
                var youtubeSettledUrl by remember { mutableStateOf<String?>(null) }
                var youtubeHandoff by remember { mutableStateOf<YouTubeSignInHandoff?>(null) }
                var browserStopped by remember { mutableStateOf(false) }
                val onYouTubeMusic = provider == "youtube" && youTubeSignInPage(pageUrl) == YouTubeSignInPage.MusicHome
                val showYouTubeWebView = provider == "youtube" &&
                    shouldShowYouTubeWebView(pageUrl, pageRevealed, saving, youtubeCompleted, youtubeLoadFailed)

                fun showYouTubePage(url: String?) {
                    val previousInteractive = youTubeSignInPage(pageUrl).interactive
                    pageUrl = url.orEmpty()
                    val page = youTubeSignInPage(url)
                    if (!page.interactive) {
                        pageRevealed = false
                    } else if (!previousInteractive) {
                        pageRevealed = false
                    }
                    if (!youtubeLoadFailed && !youtubeCompleted) {
                        status = if (page.interactive) "Sign in on the service’s secure website."
                            else "Connecting YouTube Music…"
                    }
                }
                fun openMusicHome(browser: WebView, url: String) {
                    youtubeSettledUrl = null
                    pageRevealed = false
                    status = "Connecting YouTube Music…"
                    browser.loadUrl(url)
                }
                fun retryYouTubeSignIn() {
                    val browser = view ?: return
                    youtubeLoadFailed = false
                    youtubeCompleted = false
                    youtubeSettledUrl = null
                    pageRevealed = false
                    saving = false
                    status = "Sign in on the service’s secure website."
                    youtubeHandoff = currentYouTubeHandoff()
                    browser.stopLoading()
                    browser.loadUrl(startUrl)
                }
                fun handleYouTubeLoadError(browser: WebView, url: String) {
                    if (youtubeCompleted) return
                    if (url != pageUrl && url != browser.url) return
                    pageRevealed = false
                    val page = youTubeSignInPage(url)
                    youtubeSettledUrl = url.takeUnless { page == YouTubeSignInPage.MusicHome }
                    when (page) {
                        // Even an HTTP error on the first-party return can follow
                        // a successful authentication. Let the handoff recover it.
                        YouTubeSignInPage.Landing, YouTubeSignInPage.CookieExchange -> return
                        YouTubeSignInPage.MusicHome -> {
                            val retry = youtubeHandoff?.retryMusicHome(url, failed = true)
                            if (retry != null) {
                                val failedNavigation = youtubeNavigation
                                browser.post {
                                    if (view === browser && !isFinishing && !youtubeCompleted &&
                                        failedNavigation == youtubeNavigation) {
                                        openMusicHome(browser, retry)
                                    }
                                }
                                return
                            }
                        }
                        else -> Unit
                    }
                    youtubeLoadFailed = true
                    status = "YouTube Music couldn’t load. Tap Retry to try again."
                }
                LaunchedEffect(view, showYouTubeWebView, provider) {
                    if (provider != "youtube") return@LaunchedEffect
                    val browser = view ?: return@LaunchedEffect
                    browser.isEnabled = showYouTubeWebView
                    browser.isFocusable = showYouTubeWebView
                    browser.isFocusableInTouchMode = showYouTubeWebView
                    browser.descendantFocusability = if (showYouTubeWebView) {
                        ViewGroup.FOCUS_BEFORE_DESCENDANTS
                    } else {
                        ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    }
                    browser.importantForAccessibility = if (showYouTubeWebView) {
                        View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                    } else {
                        View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    }
                    if (!showYouTubeWebView) browser.clearFocus()
                }
                LaunchedEffect(view, youtubeHandoff, youtubeCompleted) {
                    if (provider != "youtube" || youtubeCompleted) return@LaunchedEffect
                    val browser = view ?: return@LaunchedEffect
                    val handoff = youtubeHandoff ?: return@LaunchedEffect
                    var waitingPage: String? = null
                    var waitingSince = 0L
                    while (isActive && view === browser && !isFinishing && !youtubeCompleted) {
                        val settled = youtubeSettledUrl?.takeIf { it == pageUrl || it == browser.url }
                        if (settled != waitingPage) {
                            waitingPage = settled
                            waitingSince = SystemClock.elapsedRealtime()
                        }
                        val page = youTubeSignInPage(settled)
                        if (settled != null && page != YouTubeSignInPage.MusicHome) {
                            val cookies = ConnectionBrowserProfile.cookies()
                            val destination = handoff.redirect(
                                settled,
                                cookies.getCookie(YOUTUBE_MUSIC_HOME).orEmpty(),
                                cookies.getCookie(GOOGLE_ACCOUNTS).orEmpty()
                            )
                            if (destination != null) openMusicHome(browser, destination)
                            else if (!page.interactive && SystemClock.elapsedRealtime() - waitingSince >= 15_000L) {
                                youtubeLoadFailed = true
                                status = "The YouTube Music sign-in could not be confirmed. Tap Retry to try again."
                            }
                        }
                        delay(500)
                    }
                }
                LaunchedEffect(view, onYouTubeMusic, youtubeNavigation, youtubeLoadFailed) {
                    val browser = view ?: return@LaunchedEffect
                    if (!onYouTubeMusic || youtubeLoadFailed || youtubeCompleted) return@LaunchedEffect
                    saving = true
                    status = "Confirming your YouTube Music sign-in…"
                    try {
                        val session = awaitYouTubeWebSession(
                            currentUrl = {
                                val current = browser.url
                                val settled = youtubeSettledUrl
                                current?.takeIf {
                                    youTubeSignInPage(it) == YouTubeSignInPage.MusicHome &&
                                        settled != null &&
                                        (settled == it || isSameYouTubeMusicSessionUrl(settled, it))
                                }
                            },
                            readIdentity = { browser.readYouTubeIdentity() },
                            readCookie = {
                                val page = browser.url?.takeIf(::isYouTubeMusicPage)
                                if (page == null) "" else ConnectionBrowserProfile.cookies().let { cookies ->
                                    cookies.getCookie(page).orEmpty()
                                        .ifBlank { cookies.getCookie(YOUTUBE_MUSIC_HOME).orEmpty() }
                                }
                            },
                            currentNavigation = { youtubeNavigation },
                            verifiedProfileName = ::verifyYouTubeSession,
                            onSignedOut = { url ->
                                youtubeHandoff?.retryMusicHome(url)?.let { openMusicHome(browser, it) }
                            }
                        )
                        if (session == null) {
                            if (!youtubeCompleted) {
                                status = "The YouTube Music sign-in could not be confirmed. Tap Retry to sign in again."
                                youtubeLoadFailed = true
                            }
                        } else if (view === browser && !isFinishing && !youtubeCompleted &&
                            isSameYouTubeMusicSessionUrl(session.pageUrl, browser.url) &&
                            session.navigation == youtubeNavigation) {
                            youtubeCompleted = true
                            status = "Saving your YouTube Music connection…"
                            withContext(NonCancellable) {
                                val store = ConnectionStore.get(this@ConnectionLoginActivity)
                                val saved = store.addYouTube(session.name, session.cookie, session.visitor, session.profile, session.user)
                                withContext(Dispatchers.IO) { runCatching { ConnectionBrowserProfile.cookies().flush() } }
                                store.refreshYouTubeProfileName(saved)
                                runCatching { browser.stopLoading() }
                                finish()
                            }
                        } else if (view === browser && !isFinishing && !youtubeCompleted &&
                            session.navigation == youtubeNavigation) {
                            status = "The YouTube Music sign-in could not be confirmed. Tap Retry to sign in again."
                            youtubeLoadFailed = true
                        }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) {
                        youtubeCompleted = false
                        status = "The secure connection could not be saved. Tap Retry to sign in again."
                        youtubeLoadFailed = true
                    }
                    finally { saving = false }
                }
                fun saveSpotify(session: SpotifyConnection) {
                    pendingSpotify = session
                    if (saving || isFinishing) return
                    saving = true
                    lifecycleScope.launch {
                        try {
                            delay(1500) // Allow the first-party player to supply its companion client token.
                            val captured = pendingSpotify ?: session
                            ConnectionStore.get(this@ConnectionLoginActivity).change {
                                it.copy(spotify = captured.copy(connectionId = java.util.UUID.randomUUID().toString()))
                            }; finish()
                        }
                        catch (_: Exception) { saving = false; status = "The secure connection could not be saved. Try again." }
                    }
                }
                Surface(Modifier.fillMaxSize(), color = appColors.scaffoldBackground) {
                    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            TextButton(
                                onClick = { finish() },
                                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("connection_login_close")
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "Close", modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Close")
                            }
                            Text(
                                if (provider == "youtube") "YouTube Music" else "Spotify",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = appColors.textPrimary
                            )
                            if (provider == "youtube" && youtubeLoadFailed && !youtubeCompleted) {
                                TextButton(
                                    enabled = view != null && !saving,
                                    onClick = { retryYouTubeSignIn() },
                                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag("youtube_login_retry")
                                ) {
                                    Icon(Icons.Default.Refresh, contentDescription = "Retry", modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Retry")
                                }
                            } else {
                                Spacer(Modifier.width(72.dp))
                            }
                        }
                        Text(
                            status,
                            style = MaterialTheme.typography.bodySmall,
                            color = appColors.textSecondary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                                .testTag("connection_login_status")
                        )
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            if (!browserStopped) AndroidView(modifier = Modifier.fillMaxSize(), factory = { context ->
                                sessionWebView(context).apply {
                                    webViewClient = object : SpotifySessionClient({ session -> runOnUiThread { saveSpotify(session) } }) {
                                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                            val url = request.url.toString()
                                            if (!ConnectionHosts.allowed(url, provider)) return true
                                            if (provider != "youtube" || !request.isForMainFrame) return false
                                            if (shouldBlockYouTubeMainFrameNavigation(url, pageUrl, youtubeCompleted)) return true
                                            if (!youTubeSignInPage(url).interactive) pageRevealed = false
                                            return false
                                        }
                                        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                                            super.onPageStarted(view, url, favicon)
                                            if (provider == "youtube" && !youtubeCompleted) {
                                                youtubeNavigation++
                                                youtubeSettledUrl = null
                                                youtubeLoadFailed = false
                                                showYouTubePage(url)
                                            }
                                        }
                                        override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                                            if (provider == "youtube" && !youtubeCompleted && url != null && url == view.url &&
                                                youTubeSignInPage(url) != YouTubeSignInPage.Blocked) {
                                                showYouTubePage(url)
                                                if (youtubeSettledUrl != null || youTubeSignInPage(url) == YouTubeSignInPage.MusicHome) {
                                                    youtubeSettledUrl = url
                                                }
                                                if (isYouTubeMusicPage(url)) {
                                                    view.evaluateJavascript(PAUSE_MEDIA_SCRIPT, null)
                                                }
                                            }
                                        }
                                        override fun onPageCommitVisible(view: WebView, url: String?) {
                                            if (provider == "youtube" && !youtubeCompleted) {
                                                val activeUrl = view.url ?: url ?: return
                                                val page = youTubeSignInPage(activeUrl)
                                                if (page != YouTubeSignInPage.Blocked) {
                                                    if (pageUrl != activeUrl) showYouTubePage(activeUrl)
                                                    youtubeSettledUrl = activeUrl
                                                    if (page.interactive && !youtubeLoadFailed) pageRevealed = true
                                                    if (isYouTubeMusicPage(activeUrl)) {
                                                        view.evaluateJavascript(PAUSE_MEDIA_SCRIPT, null)
                                                    }
                                                }
                                            }
                                        }
                                        override fun onPageFinished(view: WebView, url: String?) {
                                            if (provider == "youtube" && !youtubeCompleted) {
                                                val activeUrl = view.url ?: url ?: return
                                                val page = youTubeSignInPage(activeUrl)
                                                if (page != YouTubeSignInPage.Blocked) {
                                                    if (pageUrl != activeUrl) showYouTubePage(activeUrl)
                                                    youtubeSettledUrl = activeUrl
                                                    if (page.interactive && !youtubeLoadFailed) pageRevealed = true
                                                    if (isYouTubeMusicPage(activeUrl)) {
                                                        view.evaluateJavascript(PAUSE_MEDIA_SCRIPT, null)
                                                    }
                                                }
                                            }
                                            if (provider == "spotify" && Uri.parse(url).host == "open.spotify.com") {
                                                status = "Completing your Spotify connection…"
                                                view.evaluateJavascript(PAUSE_MEDIA_SCRIPT, null)
                                            }
                                        }
                                        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                                            if (provider == "youtube" && request.isForMainFrame) handleYouTubeLoadError(view, request.url.toString())
                                        }
                                        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, error: WebResourceResponse) {
                                            if (provider == "youtube" && request.isForMainFrame) handleYouTubeLoadError(view, request.url.toString())
                                        }
                                        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                                            if (provider == "spotify") super.shouldInterceptRequest(view, request) else null
                                        override fun onRenderProcessGone(deadView: WebView, detail: RenderProcessGoneDetail): Boolean {
                                            if (view === deadView) view = null
                                            status = "The browser process stopped unexpectedly. Close and try again."
                                            browserStopped = true
                                            return true
                                        }
                                    }
                                    view = this
                                    if (provider == "youtube") {
                                        youtubeHandoff = currentYouTubeHandoff()
                                    }
                                    loadUrl(startUrl)
                                }
                            }, onRelease = {
                                if (view === it) view = null
                                if (!browserStopped) it.stopLoading()
                                it.destroy()
                            })
                            if (provider == "youtube" && (!showYouTubeWebView || browserStopped)) {
                                YouTubeBlockingOverlay(
                                    status = status,
                                    failed = youtubeLoadFailed || browserStopped,
                                    canRetry = youtubeLoadFailed && !browserStopped && view != null && !saving && !youtubeCompleted,
                                    onRetry = { retryYouTubeSignIn() }
                                )
                            }
                        }
                    }
                }
                BackHandler {
                    if ((provider == "spotify" || showYouTubeWebView) && view?.canGoBack() == true) {
                        view?.goBack()
                    } else {
                        finish()
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectionActivityTheme(context: Context, content: @Composable () -> Unit) {
    val isSystemDark = isSystemInDarkTheme()
    val effectiveDark = remember(context, isSystemDark) {
        when (ThemePreferences.getThemeMode(context)) {
            AppThemeMode.SYSTEM -> isSystemDark
            AppThemeMode.DARK -> true
            AppThemeMode.LIGHT -> false
        }
    }
    val customPalette = remember(context, effectiveDark) {
        ThemePreferences.getThemeForDarkMode(context, effectiveDark)
    }
    MyApplicationTheme(darkTheme = effectiveDark, customThemeState = customPalette, content = content)
}

/** Opaque touch-blocking cover so users can never view or interact with YouTube Music while login completes. */
@Composable
private fun YouTubeBlockingOverlay(
    status: String,
    failed: Boolean,
    canRetry: Boolean,
    onRetry: () -> Unit
) {
    val colors = LocalAppColors.current
    Surface(
        color = colors.scaffoldBackground,
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent().changes.forEach { it.consume() }
                    }
                }
            }
            .testTag("youtube_login_blocking_overlay")
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (failed) {
                Icon(
                    imageVector = Icons.Default.ErrorOutline,
                    contentDescription = "Connection error",
                    tint = colors.primaryAccent,
                    modifier = Modifier.size(44.dp)
                )
            } else {
                CircularProgressIndicator(color = colors.primaryAccent)
            }
            Spacer(Modifier.height(20.dp))
            Text(
                text = status,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = if (failed) {
                    "You can retry sign-in or close this window to return to Accounts & Connections."
                } else {
                    "Verifying your account and saving credentials. You’ll return to the app automatically."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textSecondary,
                textAlign = TextAlign.Center
            )
            if (canRetry) {
                Spacer(Modifier.height(24.dp))
                Button(
                    onClick = onRetry,
                    modifier = Modifier.defaultMinSize(minWidth = 140.dp, minHeight = 48.dp)
                        .testTag("youtube_login_overlay_retry")
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Retry sign-in")
                }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun sessionWebView(context: Context) = WebView(context).apply {
    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    ConnectionBrowserProfile.attach(this)
    settings.javaScriptEnabled = true
    settings.domStorageEnabled = true
    settings.allowFileAccess = false
    settings.allowContentAccess = false
    settings.setSupportMultipleWindows(false)
    settings.javaScriptCanOpenWindowsAutomatically = false
    settings.mediaPlaybackRequiresUserGesture = true
    settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
    settings.userAgentString = settings.userAgentString.replace("; wv", "").replace("Version/4.0 ", "")
    ConnectionBrowserProfile.cookies().setAcceptCookie(true)
    ConnectionBrowserProfile.cookies().setAcceptThirdPartyCookies(this, true)
}

/** Let the first-party web page form its token request; no client secrets or token algorithms are embedded. */
private open class SpotifySessionClient(private val onSession: (SpotifyConnection) -> Unit) : WebViewClient() {
    @Volatile private var bearer = ""
    @Volatile private var expiry = 0L
    @Volatile private var clientToken = ""
    @Volatile private var firstPartyActive = false
    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
        firstPartyActive = url?.let(Uri::parse)?.let { it.scheme == "https" && it.host == "open.spotify.com" } == true
    }
    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        val url = request.url
        if (url.scheme != "https" || !firstPartyActive) return null
        if (url.host == "api-partner.spotify.com") {
            val authorization = request.requestHeaders.entries.firstOrNull { it.key.equals("authorization", true) }?.value.orEmpty()
            if (authorization.startsWith("Bearer ") && bearer != authorization.removePrefix("Bearer ")) {
                bearer = authorization.removePrefix("Bearer "); expiry = System.currentTimeMillis() + 15 * 60_000L
            }
            val token = request.requestHeaders.entries.firstOrNull { it.key.equals("client-token", true) }?.value
            if (!token.isNullOrBlank()) { clientToken = token; publish() }
        }
        if (url.host != "open.spotify.com" || url.path != "/api/token" || request.method != "GET") return null
        return runCatching {
            val cookie = ConnectionBrowserProfile.cookies().getCookie("https://open.spotify.com").orEmpty()
            val forwarded = Request.Builder().url(url.toString()).header("Cookie", cookie).apply {
                request.requestHeaders.filterKeys { !it.equals("cookie", true) && !it.equals("host", true) }
                    .forEach { (key, value) -> header(key, value) }
            }.build()
            http.newCall(forwarded).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val source = response.body.source()
                if (source.request(512 * 1024L + 1)) return@use null
                val bytes = source.readByteArray()
                val body = JSONObject(String(bytes, Charsets.UTF_8))
                if (!body.optBoolean("isAnonymous", true) && body.optString("accessToken").isNotBlank()) {
                    bearer = body.getString("accessToken")
                    expiry = body.optLong("accessTokenExpirationTimestampMs", System.currentTimeMillis() + 30 * 60_000L)
                    publish()
                }
                WebResourceResponse("application/json", "UTF-8", response.code, response.message.ifBlank { "OK" },
                    mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(bytes))
            }
        }.getOrNull()
    }
    private fun publish() {
        if (bearer.isBlank() || clientToken.isBlank()) return
        val cookie = ConnectionStore.cookieValue(ConnectionBrowserProfile.cookies().getCookie("https://open.spotify.com").orEmpty(), "sp_dc")
        if (cookie.isNotBlank()) onSession(SpotifyConnection(cookie, bearer, expiry, clientToken = clientToken))
    }
    companion object {
        private val http by lazy {
            OkHttpClient.Builder().apply {
                // This first-party token fetch is part of the browser's sign-in flow.
                val platformProxy = com.example.network.AppNetworkProxy.platformSelector()
                if (platformProxy == null) proxy(java.net.Proxy.NO_PROXY) else proxySelector(platformProxy)
            }.followRedirects(false).connectTimeout(10, TimeUnit.SECONDS).callTimeout(20, TimeUnit.SECONDS).build()
        }
    }
}

internal suspend fun refreshSpotifySession(context: Context, saved: SpotifyConnection): SpotifyConnection = withContext(Dispatchers.Main) {
    val result = CompletableDeferred<Unit>()
    var latest: SpotifyConnection? = null
    val cookies = ConnectionBrowserProfile.cookies()
    val cookieReady = CompletableDeferred<Boolean>()
    cookies.setCookie("https://open.spotify.com", "sp_dc=${saved.cookie}; Domain=.spotify.com; Path=/; Secure; HttpOnly") {
        cookieReady.complete(it)
    }
    check(withTimeout(10_000) { cookieReady.await() }) { "Spotify session cookie could not be restored" }
    val view = sessionWebView(context).apply {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            runCatching { setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false) }
        }
        runCatching { setLayerType(android.view.View.LAYER_TYPE_SOFTWARE, null) }
    }
    var destroyedByCrash = false
    try {
        view.webViewClient = object : SpotifySessionClient({ session -> view.post {
            // Ignore the cached pair that triggered recovery; let the page finish renewing it.
            if (session.bearer != saved.bearer || session.clientToken != saved.clientToken) {
                latest = session
                result.complete(Unit)
            }
        } }) {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = !ConnectionHosts.allowed(request.url.toString(), "spotify")
            override fun onRenderProcessGone(deadView: WebView, detail: RenderProcessGoneDetail): Boolean {
                destroyedByCrash = true
                runCatching { deadView.destroy() }
                result.completeExceptionally(java.io.IOException("Spotify refresh renderer stopped"))
                return true
            }
        }
        // A detached view still needs a viewport for the web player to initialize its library requests.
        val viewportWidth = (360 * context.resources.displayMetrics.density).toInt().coerceAtLeast(1)
        val viewportHeight = (640 * context.resources.displayMetrics.density).toInt().coerceAtLeast(1)
        view.measure(android.view.View.MeasureSpec.makeMeasureSpec(viewportWidth, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(viewportHeight, android.view.View.MeasureSpec.EXACTLY))
        view.layout(0, 0, viewportWidth, viewportHeight)
        // The web player performs its own challenge and token refresh with the stored session.
        view.loadUrl("https://open.spotify.com/?connection_refresh=${System.currentTimeMillis()}")
        withTimeout(45_000) { result.await(); checkNotNull(latest) }
    } finally {
        if (!destroyedByCrash) {
            runCatching { view.stopLoading() }
            runCatching { view.destroy() }
        }
    }
}

/** Removing credentials and clearing their browser session must survive leaving Settings. */
internal suspend fun disconnectBrowserAccount(
    provider: String, clearBrowserData: suspend (String) -> Unit = ::clearConnectionBrowserData,
    removeConnection: suspend () -> Unit
) = withContext(NonCancellable) {
    removeConnection()
    clearBrowserData(provider)
}

private suspend fun clearConnectionBrowserData(provider: String) = withContext(Dispatchers.Main) {
    if (!ConnectionBrowserProfile.isSupported()) return@withContext
    val profile = ConnectionBrowserProfile.profile()
    val sites = if (provider == "youtube") listOf("youtube.com", "google.com") else listOf("spotify.com")
    if (WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)) {
        val removed = withTimeoutOrNull(5_000L) {
            sites.forEach { site ->
                suspendCancellableCoroutine { continuation ->
                    WebStorageCompat.deleteBrowsingDataForSite(profile.webStorage, "https://$site/") {
                        if (continuation.isActive) continuation.resume(Unit)
                    }
                }
            }
            true
        }
        if (removed == true) return@withContext
    }
    val origins = if (provider == "youtube") listOf(YOUTUBE_MUSIC_HOME, "https://www.youtube.com/", "https://accounts.google.com/", "https://google.com/")
        else listOf("https://open.spotify.com/", "https://accounts.spotify.com/", "https://spotify.com/")
    val cookies = profile.cookieManager
    origins.forEach { origin ->
        profile.webStorage.deleteOrigin(origin.removeSuffix("/"))
        val host = Uri.parse(origin).host.orEmpty()
        val domain = sites.firstOrNull { host == it || host.endsWith(".$it") } ?: return@forEach
        cookies.getCookie(origin).orEmpty().split(';').map { it.substringBefore('=').trim() }.filter(String::isNotBlank).forEach { name ->
            cookies.setCookie(origin, "$name=; Max-Age=0; Path=/; Secure")
            cookies.setCookie(origin, "$name=; Max-Age=0; Path=/; Domain=.$domain; Secure")
        }
    }
    withContext(Dispatchers.IO) { cookies.flush() }
}

private suspend fun WebView.readYouTubeIdentity(): String? = suspendCancellableCoroutine { continuation ->
    evaluateJavascript(YOUTUBE_IDENTITY) { if (continuation.isActive) continuation.resume(it) }
}

private fun currentYouTubeHandoff(): YouTubeSignInHandoff = ConnectionBrowserProfile.cookies().let { cookies ->
    YouTubeSignInHandoff(cookies.getCookie(YOUTUBE_MUSIC_HOME).orEmpty(), cookies.getCookie(GOOGLE_ACCOUNTS).orEmpty())
}

private suspend fun verifyYouTubeSession(session: YouTubeWebSession): String? {
    val account = YouTubeAudioStreamService.discoveryConnection(session.cookie, session.visitor, session.profile, session.user)
    return try {
        youtubeProfileName(JSONObject(YouTubeAudioStreamService.connectedDiscoveryResponse(account, "accountMenu")))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}

private const val PAUSE_MEDIA_SCRIPT =
    "document.querySelectorAll('audio,video').forEach(function(m){m.pause();m.muted=true;});"

private const val YOUTUBE_IDENTITY = """(function(){
  if(location.origin !== 'https://music.youtube.com' || document.readyState === 'loading') return null;
  const config = window.ytcfg, legacy = window.yt && window.yt.config_;
  function get(key) {
    const value = config && typeof config.get === 'function' ? config.get(key) : null;
    return value != null ? value : (config && config.data_ && config.data_[key]) ?? (legacy && legacy[key]);
  }
  const loggedIn = get('LOGGED_IN'), context = get('INNERTUBE_CONTEXT') || {}, sessionIndex = get('SESSION_INDEX');
  return {loggedIn:typeof loggedIn === 'boolean' ? loggedIn : null, name:get('ACCOUNT_NAME')||get('CHANNEL_NAME')||'YouTube Music',
    visitor:get('VISITOR_DATA')||(context.client && context.client.visitorData)||'',
    page:get('DELEGATED_SESSION_ID')||(context.user && context.user.onBehalfOfUser)||'', sync:get('DATASYNC_ID')||'',
    user:String(sessionIndex == null || sessionIndex === '' ? new URLSearchParams(location.search).get('authuser') || '0' : sessionIndex)};
})()
"""
